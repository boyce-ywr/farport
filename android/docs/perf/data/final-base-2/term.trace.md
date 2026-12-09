trace window: 5736 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     106.3     1.31     2.59
traversal                                                74      70.8     0.96     1.42
draw-VRI[MainActivity]                                   74      70.2     0.95     1.41
Record View#draw()                                       74      66.4     0.90     1.36
AndroidOwner:draw                                        74      65.3     0.88     1.34
input                                                    81      23.7     0.29     0.92
VRI[MainActivity]                                        81      23.5     0.29     0.90
AndroidOwner:onTouch                                     96      19.2     0.20     0.74
animation                                                74      11.4     0.15     0.42
postAndWait                                              74       3.3     0.04     0.26
deliverInputEvent src=0x# eventTimeNano=# id=0xe#a        1       1.2     1.18     1.18
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.03
ViewPostImeInputStage id=0xe#a                            1       0.8     0.84     0.84
deliverInputEvent src=0x# eventTimeNano=# id=0xee#a9      1       0.8     0.84     0.84
ViewPostImeInputStage id=0xee#a9d                         1       0.8     0.82     0.82
deliverInputEvent src=0x# eventTimeNano=# id=0xe#ec3      1       0.6     0.58     0.58
ViewPostImeInputStage id=0xe#ec3                          1       0.6     0.56     0.56
deliverInputEvent src=0x# eventTimeNano=# id=0xf#         2       0.5     0.23     0.24
ViewPostImeInputStage id=0xf#                             2       0.4     0.22     0.23
deliverInputEvent src=0x# eventTimeNano=# id=0xc#c        1       0.4     0.38     0.38
deliverInputEvent src=0x# eventTimeNano=# id=0xc3bf#      1       0.4     0.38     0.38
deliverInputEvent src=0x# eventTimeNano=# id=0xdef#a      1       0.4     0.38     0.38
deliverInputEvent src=0x# eventTimeNano=# id=0xee17e      1       0.4     0.37     0.37
ViewPostImeInputStage id=0xc#c                            1       0.4     0.36     0.36
ViewPostImeInputStage id=0xc3bf#c                         1       0.4     0.36     0.36
deliverInputEvent src=0x# eventTimeNano=# id=0xcb#cf      1       0.4     0.36     0.36
ViewPostImeInputStage id=0xdef#a                          1       0.4     0.35     0.35
ViewPostImeInputStage id=0xee17eebd                       1       0.3     0.35     0.35
deliverInputEvent src=0x# eventTimeNano=# id=0xffedf      1       0.3     0.34     0.34
deliverInputEvent src=0x# eventTimeNano=# id=0xfd2b#      1       0.3     0.34     0.34
ViewPostImeInputStage id=0xcb#cfe                         1       0.3     0.33     0.33
deliverInputEvent src=0x# eventTimeNano=# id=0xdb97d      1       0.3     0.33     0.33
deliverInputEvent src=0x# eventTimeNano=# id=0xf#b70      1       0.3     0.32     0.32
deliverInputEvent src=0x# eventTimeNano=# id=0xf5da3      1       0.3     0.32     0.32
deliverInputEvent src=0x# eventTimeNano=# id=0xf37e6      1       0.3     0.32     0.32
deliverInputEvent src=0x# eventTimeNano=# id=0xc#d92      1       0.3     0.32     0.32
ViewPostImeInputStage id=0xfd2b#e                         1       0.3     0.31     0.31
deliverInputEvent src=0x# eventTimeNano=# id=0xecd5a      1       0.3     0.31     0.31
ViewPostImeInputStage id=0xffedf48c                       1       0.3     0.31     0.31
ViewPostImeInputStage id=0xc#d92                          1       0.3     0.31     0.31

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               74     405.3     5.48    45.50
Drawing  0.00  0.00 #.00 #.00                            74     399.5     5.40    45.30
eglSwapBuffersWithDamageKHR                              74     362.9     4.90    42.12
egl::Surface::swapWithDamage                             74     362.5     4.90    42.11
WindowSurfaceVk::swapImpl                                74     362.2     4.89    42.10
WindowSurfaceVk::present                                 74     362.1     4.89    42.10
QueuePresentKHR                                          74     358.8     4.85    42.06
flush commands                                           74      18.5     0.25     2.89
~GraphicBuffer                                           74      14.5     0.20     0.27
freeBuffer                                               74      14.5     0.20     0.27
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    148      10.8     0.07     2.66
queueBuffer                                             148       8.8     0.06     0.14
FillRectOp                                              444       3.8     0.01     2.55
ContextVk::flushAndSubmitCommands                       148       3.6     0.02     0.06
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          74       3.3     0.05     0.07
Renderer::flushRenderPassCommands                       148       2.4     0.02     0.04
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    148       2.4     0.02     0.06
PathStencilCoverOp                                      148       2.2     0.01     0.04
RenderPassCommandBufferHelper::flushToPrimary           148       2.2     0.01     0.04
AtlasTextOp                                             296       2.0     0.01     0.02
SecondaryCommandBuffer::executeCommands                 222       1.8     0.01     0.04
syncFrameState                                           74       1.7     0.02     0.04
prepareTree                                              74       1.5     0.02     0.04
FramebufferVk::clear                                    222       1.5     0.01     0.03
Clear                                                   148       1.4     0.01     0.03
GetPhysicalDeviceSurfaceCapabilitiesKHR                 222       1.2     0.01     0.01
reportMetricsWithPresentTime                             74       1.2     0.02     0.46
importBuffer                                             74       1.2     0.02     0.04
GetPhysicalDeviceSurfaceCapabilities2KHR                222       1.1     0.00     0.01
Renderer::flushOutsideRPCommands                         74       1.1     0.01     0.03
Acquire Swap Image Before Swap                           74       1.0     0.01     0.11
query                                                  1702       1.0     0.00     0.01
AcquireNextImageKHR                                      74       0.9     0.01     0.11
CommandQueue::submitCommands                            148       0.8     0.01     0.02
CircularRRectOp                                         296       0.7     0.00     0.02
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     74       0.7     0.01     0.10
DrawAtlasPathOp                                         148       0.6     0.00     0.02
egl::Surface::prepareSwap                               148       0.6     0.00     0.01
CommandQueue::queueSubmit                               148       0.5     0.00     0.01
dumpingMemoryStatistics                                  74       0.4     0.01     0.02
